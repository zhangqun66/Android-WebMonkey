# 第 11 期 fix24-py：按 FongMi《Python 爬蟲舊 API 遷移》補齊最新寫法。
# fix23 已有 NetAdapter/JsAdapter（對照 FongMi runtime/net.py），本輪補：
#   self.local（LocalAdapter，内存 + filesDir 落盘）、self.dialog（第 11 期
#   fix25-dialog 起调宿主 Java 桥接 SpiderDialogBridge，不再是明桩）、
#   net.session/batch/ws/connect、getCookie/setCookie
#   （session jar 版）/getUserAgent、peek/refresh/cachedText 的文档语义、
#   json 非 2xx 抛错、req 的 redirect/callTimeout/cookie/buffer/body、
#   超时默认改 10000 毫秒、StreamReader.read(size)。
# 接口形状以迁移文档为准，细节对 FongMi/TV fongmi 分支
# chaquo/src/main/python/runtime/net.py、runtime/dialog.py、app.py 核实过。
# 后端仍是 requests / QuickJS wrapper，不是 FongMi 的 Java Net / Js 门面，
# 做不到的明确报错，不装成功。9978 代理服务不在本轮。
#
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

import base64
import hashlib
import json
import os
import re
import threading
import time
from http.cookies import SimpleCookie
from urllib.parse import urlsplit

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


def _timeout_seconds(options, default_ms=10000):
    """options 里的 timeout / callTimeout 都是毫秒（迁移文档）；requests 要秒。
    timeout 管单次连接/读写，callTimeout 管整次请求。requests 没有整次
    请求的总时限，这里取两者中较小的那个当 requests 超时（近似实现，
    见 APPLY）；都没写时默认 10000 毫秒（迁移文档的新默认值，fix23 是 15000）。"""
    options = {} if options is None else options
    values = []
    for key in ("timeout", "callTimeout"):
        value = options.get(key)
        if value is not None:
            values.append(_milliseconds(value, key))
    if not values:
        return default_ms / 1000.0
    return min(values) / 1000.0


def _request_kwargs(url, options):
    """把新版 options 翻成 requests 参数。
    键（迁移文档 + 样例核对）：headers、params、method、postType、data、body、
    timeout（毫秒）、callTimeout（毫秒，取两者较小值当 requests 超时）、
    redirect（0 = 不跟随重定向）、cookie（False = 不用 session 的 Cookie）。
    postType："json" = data 当 JSON 体；"form" = data 当表单；"form-data" =
    data 当 multipart 文字字段；"raw" = data 当原始体；不写时 dict 当表单、
    str/bytes 当原始体。body 与 data 互斥：body 是已编码文字或 0~255 整数 list。
    未列出的键一律忽略，不报错。"""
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
    body = options.get("body")
    if data is not None and body is not None:
        raise ValueError("Request data and body are mutually exclusive")
    post_type = options.get("postType")
    if post_type is not None and post_type not in ("json", "form", "form-data", "raw"):
        raise ValueError("Unknown postType: %s" % (post_type,))
    redirect = options.get("redirect")
    if redirect is not None and (isinstance(redirect, bool) or not isinstance(redirect, int)):
        raise TypeError("Request redirect requires an integer")
    cookie = options.get("cookie")
    if cookie is not None and not isinstance(cookie, bool):
        raise TypeError("Request cookie requires a boolean")
    kwargs = {
        "method": method,
        "url": url,
        "headers": dict(headers) if headers else None,
        "params": params,
        "timeout": _timeout_seconds(options),
    }
    if redirect == 0:
        # 迁移文档：redirect: 0 = 不跟随重定向（对应 requests allow_redirects=False）。
        kwargs["allow_redirects"] = False
    if body is not None:
        if isinstance(body, str):
            kwargs["data"] = body
        elif isinstance(body, list) and all(
            isinstance(v, int) and not isinstance(v, bool) and 0 <= v <= 255 for v in body
        ):
            kwargs["data"] = bytes(body)
        else:
            raise TypeError("Request body requires text or a 0..255 integer list")
    elif data is not None:
        if post_type == "json":
            kwargs["json"] = data
        elif post_type == "form-data":
            # multipart 文字字段：requests 的 files=(None, value) 即纯文本字段。
            if not isinstance(data, dict):
                raise TypeError("form-data requires a dict of text fields")
            kwargs["files"] = {key: (None, str(value)) for key, value in data.items()}
        else:
            # "form" / "raw" / 缺省：都按 requests 的 data 发
            #（dict -> 表单，str/bytes -> 原始体）。
            kwargs["data"] = data
    return kwargs


# ---------------------------------------------------------------------------
# StreamReader：openStream 返回的读端。迁移文档：reader.read(size) 取 bytes，
# EOF 返回 None，size 默认 65536，范围 1~1048576；另有 .code。
# 内部用 iter_content(65536) 拉数据，再按 size 切片，保证每次最多返回 size
# 字节（fix23 是固定 65536 一块，不接受 size 参数）。
# ---------------------------------------------------------------------------

class StreamReader:
    def __init__(self, response):
        self._response = response
        self.code = response.status_code
        self._iterator = None
        self._buffer = b""
        self._exhausted = False

    def read(self, size=65536):
        if isinstance(size, bool) or not isinstance(size, int) or not 1 <= size <= 1048576:
            raise ValueError("Chunk size must be 1..1048576 bytes")
        while len(self._buffer) < size and not self._exhausted:
            if self._iterator is None:
                self._iterator = self._response.iter_content(chunk_size=65536)
            try:
                chunk = next(self._iterator)
            except StopIteration:
                self._exhausted = True
                break
            if chunk:
                self._buffer += chunk
        if not self._buffer:
            return None
        result, self._buffer = self._buffer[:size], self._buffer[size:]
        return result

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

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc_value, traceback):
        self.close()


# ---------------------------------------------------------------------------
# SocketAdapter：net.connect 返回的 socket。包一层 websocket-client 连接。
# send(data) 发 str/bytes；close()/cancel() 关闭；可作上下文管理器。
# FongMi 的 SocketAdapter 也是这三个方法 + 上下文管理器。
# ---------------------------------------------------------------------------

class SocketAdapter:
    def __init__(self, conn):
        self._conn = conn
        self._closed = False
        self._lock = threading.Lock()

    def _replace(self, conn):
        # connect 的重连用：换掉底层连接（读线程调，已加锁）。
        with self._lock:
            self._conn = conn

    def is_closed(self):
        with self._lock:
            return self._closed

    def send(self, data):
        if not isinstance(data, (str, bytes, bytearray)):
            raise TypeError("send requires text or bytes")
        with self._lock:
            if self._closed:
                raise RuntimeError("WebSocket is closed")
            self._conn.send(data)

    def close(self):
        with self._lock:
            if self._closed:
                return
            self._closed = True
            conn = self._conn
        try:
            conn.close()
        except Exception:
            pass

    def cancel(self):
        self.close()

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc_value, traceback):
        self.close()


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

    def _do_request(self, kwargs, options):
        """发一次请求。默认走本 session（自动带 Cookie、自动存 Set-Cookie）；
        options cookie: False 时走一次性的 requests.request（不带也不存
        Cookie，隔离请求）。"""
        if options.get("cookie") is False:
            return requests.request(**kwargs)
        return self._session.request(**kwargs)

    def req(self, url, options=None):
        if not isinstance(url, str):
            raise TypeError("Request requires a URL string")
        kwargs = _request_kwargs(url, options)
        options = {} if options is None else options
        try:
            rsp = self._do_request(kwargs, options)
        except requests.RequestException as error:
            # 样例用 response.get("error") 判断失败，所以网络错也返回 dict
            #（带 error、code 0），而不是抛出来。
            return {"code": 0, "headers": {}, "contentType": "", "content": "", "error": str(error)}
        content_type = rsp.headers.get("Content-Type", "")
        buffer = options.get("buffer")
        if buffer is not None:
            if isinstance(buffer, bool) or not isinstance(buffer, int) or not 0 <= buffer <= 3:
                raise ValueError("Request buffer must be an integer 0..3")
            if buffer == 3:
                content = rsp.content
            elif buffer == 2:
                content = base64.b64encode(rsp.content).decode("ascii")
            elif buffer == 1:
                content = [b - 256 if b >= 128 else b for b in rsp.content]
            else:
                content = rsp.text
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
        # 迁移文档：网络失败、HTTP 非 2xx 或无效 JSON 都抛出来，不包成
        # {"error": ...}，也不把错误伪装成成功空列表。样例的 _douyu 只认
        # 接口 JSON 里的 error 字段，HTTP 层面的失败必须在这里抛。
        kwargs = _request_kwargs(url, options)
        options = {} if options is None else options
        rsp = self._do_request(kwargs, options)
        if not 200 <= rsp.status_code < 300:
            raise ValueError("net.json: HTTP %s from %s" % (rsp.status_code, url))
        text = rsp.text
        try:
            return json.loads(text, parse_constant=_invalid_constant)
        except ValueError:
            raise ValueError("net.json: invalid JSON from %s (HTTP %s)" % (url, rsp.status_code))

    def getCookie(self, url):
        # 返回该 URL 会带上的 Cookie 头（本 session 的 cookie jar 里匹配的）。
        # 注意：这只是本 session 自己的 Cookie，不是 Android WebView 的
        # Cookie——迁移文档说的 getCookie/setCookie 读写 WebView Cookie，
        # 需要 Java CookieManager 桥接，本轮没做（见 APPLY）。
        if not isinstance(url, str):
            return ""
        try:
            from urllib.request import Request as _UrlRequest

            req = _UrlRequest(url)
            self._session.cookies.add_cookie_header(req)
            return req.get_header("Cookie") or ""
        except Exception:
            return ""

    def setCookie(self, url, cookie):
        # 把一条 Set-Cookie 字符串写进本 session 的 cookie jar（按 URL 的 host）。
        # 同 getCookie：只动本 session 的 jar，不碰 WebView Cookie。
        if not isinstance(url, str) or not isinstance(cookie, str):
            raise TypeError("setCookie requires a URL string and cookie string")
        parts = urlsplit(url)
        host = parts.hostname or ""
        if not host:
            raise ValueError("setCookie requires a URL with a host")
        path = parts.path or "/"
        if "/" in path[1:]:
            path = path.rsplit("/", 1)[0] + "/"
        parsed = SimpleCookie()
        try:
            parsed.load(cookie)
        except Exception:
            raise ValueError("setCookie requires a valid Set-Cookie string")
        if not parsed:
            raise ValueError("setCookie requires a valid Set-Cookie string")
        for morsel in parsed.values():
            domain = morsel.get("domain") or host
            cookie_path = morsel.get("path") or path
            self._session.cookies.set(morsel.key, morsel.value, domain=domain, path=cookie_path)
        return True

    def getUserAgent(self):
        # 固定默认值。FongMi 返回 App 的 UA（Java WebSettings），我们这里
        # 拿不到 App 的 UA（需要 Java 桥接），所以返回一个固定的现代 Chrome UA。
        # 蜘蛛把它放进 headers 用，和 game_live 自带 UA 的做法一致。
        return (
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        )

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
        if ttl == 0:
            # 迁移文档：ttl=0 不缓存，直接返回，不存。
            return text
        # persist=True 也只放内存（不落盘），下次启动重取；已在 APPLY 里说明。
        self._cache[key] = (text, time.monotonic() + ttl / 1000.0)
        return text

    def refresh(self, key, options, loader):
        # 迁移文档：refresh 立即返回并背景更新。FongMi 的 refresh 不返回值
        #（调 Java native，后台跑 loader），所以这里返回 None，后台线程
        # 跑完 loader 再写缓存；失败就下次再说，旧值保留。
        #（fix23 是同步跑 loader 并返回新值，不符合文档，改掉。）
        if not isinstance(key, str) or not key or not isinstance(options, dict) or not callable(loader):
            raise ValueError("refresh requires a key, options and callable loader")
        ttl = options.get("ttl")
        _milliseconds(ttl, "refresh")
        for flag in ("stale", "persist"):
            if flag in options and not isinstance(options[flag], bool):
                raise TypeError("refresh %s requires a boolean" % flag)

        def _do_refresh():
            try:
                value = loader()
                text = json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
                if ttl != 0:
                    self._cache[key] = (text, time.monotonic() + ttl / 1000.0)
            except Exception:
                pass

        threading.Thread(target=_do_refresh, daemon=True).start()
        return None

    def peek(self, key):
        # 迁移文档：peek 可读到过期值。没有这项才返回 None。
        #（fix23 是过期返回 None，不符合文档，改掉。）
        entry = self._cache.get(key)
        if entry is None:
            return None
        text, expire = entry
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

    # -- session / batch ------------------------------------------------------

    def session(self):
        # 迁移文档：建立独立 Cookie 与生命周期的子 session，用完关闭。
        # 新的 NetAdapter：自己的 requests.Session（独立 Cookie）+ 自己的
        # 缓存。关闭它只释放自己的请求/Cookie/缓存，不关父站点的。
        return NetAdapter()

    def batch(self, requests, limit=4):
        # 迁移文档：固定 HTTP 批次，每笔 {"url", "options"}，逐一检查
        # error/code，保留输入顺序。FongMi 用 Java 并行，我们顺序执行
        #（limit 只校验，不并行；样例的批次都很小）。
        # 注意参数名叫 requests（和 FongMi 签名一致，方便按关键字调用），
        # 方法体内不引用 requests 模块，没有遮蔽问题。
        if not isinstance(requests, list) or isinstance(limit, bool) or not isinstance(limit, int) or limit < 1:
            raise ValueError("batch requires a request list and positive limit")
        for item in requests:
            if not isinstance(item, dict) or not isinstance(item.get("url"), str) or item.get("options") is not None and not isinstance(item["options"], dict):
                raise ValueError("Invalid batch request")
        return [self.req(item["url"], item.get("options") or {}) for item in requests]

    # -- websocket ------------------------------------------------------------

    def ws(self, url, options=None):
        # 迁移文档：单次 WebSocket 交换，成功 code 为 101，收到首个完整
        # 讯息后关闭。返回和 req 一样的 dict 形状（content 是首条消息，
        # str 或 bytes）。需要 websocket-client（pip，见 build.gradle）。
        # 没装时明确报错，不装成功。
        if not isinstance(url, str) or (options is not None and not isinstance(options, dict)):
            raise TypeError("WebSocket requires a URL string and options dict")
        try:
            import websocket
        except ImportError:
            raise RuntimeError(
                "net.ws needs the websocket-client pip package "
                "(add install \"websocket-client\" to the pip block in build.gradle)"
            )
        options = {} if options is None else options
        headers = options.get("headers")
        if headers is not None and not isinstance(headers, dict):
            raise TypeError("WebSocket headers require a dict")
        header_list = ["%s: %s" % (key, value) for key, value in (headers or {}).items()]
        try:
            conn = websocket.create_connection(
                url, timeout=_timeout_seconds(options), header=header_list or None
            )
        except Exception as error:
            return {"code": 0, "headers": {}, "contentType": "", "content": "", "error": str(error)}
        try:
            message = conn.recv()
        except Exception as error:
            try:
                conn.close()
            except Exception:
                pass
            return {"code": 0, "headers": {}, "contentType": "", "content": "", "error": str(error)}
        try:
            headers_out = dict(getattr(conn, "headers", {}) or {})
        except Exception:
            headers_out = {}
        try:
            conn.close()
        except Exception:
            pass
        return {"code": 101, "headers": headers_out, "contentType": "", "content": message}

    def connect(self, url, options, callback):
        # 迁移文档：持续 WebSocket，立即回传 socket，callback 接收
        # (socket, event)。event 是 dict：open / message（content 是 str
        # 或 bytes，binary 标明是否二进制）/ close / error。每次 open
        # 重新订阅；reconnect: True 时连接意外断开会重连（最多 5 次，
        # 间隔 1 秒，没有 FongMi 那种心跳管理，见 APPLY）。
        # 需要 websocket-client（pip）。初始连接失败直接抛出来。
        if not callable(callback):
            raise TypeError("connect requires a callable listener")
        if not isinstance(url, str) or (options is not None and not isinstance(options, dict)):
            raise TypeError("connect requires a URL string and options dict")
        try:
            import websocket
        except ImportError:
            raise RuntimeError(
                "net.connect needs the websocket-client pip package "
                "(add install \"websocket-client\" to the pip block in build.gradle)"
            )
        options = {} if options is None else options
        headers = options.get("headers")
        if headers is not None and not isinstance(headers, dict):
            raise TypeError("WebSocket headers require a dict")
        timeout = _timeout_seconds(options)
        header_list = ["%s: %s" % (key, value) for key, value in (headers or {}).items()]
        reconnect = options.get("reconnect") is True
        conn = websocket.create_connection(url, timeout=timeout, header=header_list or None)
        socket = SocketAdapter(conn)
        try:
            callback(socket, {"type": "open"})
        except Exception:
            pass

        def _reader():
            attempts = 0
            current = conn
            while True:
                try:
                    message = current.recv()
                except Exception as error:
                    if reconnect and not socket.is_closed() and attempts < 5:
                        attempts += 1
                        time.sleep(1)
                        try:
                            new_conn = websocket.create_connection(
                                url, timeout=timeout, header=header_list or None
                            )
                        except Exception:
                            continue
                        socket._replace(new_conn)
                        current = new_conn
                        try:
                            callback(socket, {"type": "open"})
                        except Exception:
                            pass
                        continue
                    # 连接断了。本地关的 / 对端干净关的，不报 error；
                    # 其它错误（超时、断连）报 error。两种情况最后都发 close。
                    if not socket.is_closed() and not isinstance(
                        error, websocket.WebSocketConnectionClosedException
                    ):
                        try:
                            callback(socket, {"type": "error", "content": str(error)})
                        except Exception:
                            pass
                    break
                if message is None:
                    break
                try:
                    callback(
                        socket,
                        {
                            "type": "message",
                            "content": message,
                            "binary": isinstance(message, (bytes, bytearray)),
                        },
                    )
                except Exception:
                    pass
                attempts = 0
            # 连接结束（本地关 / 对端关 / 出错），发一次 close，并确保底层关掉。
            try:
                callback(socket, {"type": "close"})
            except Exception:
                pass
            socket.close()

        threading.Thread(target=_reader, daemon=True).start()
        return socket

    def download(self, url, path, options=None):
        raise RuntimeError("net.download is not implemented in this adapter")

    def close(self):
        try:
            self._session.close()
        except Exception:
            pass
        try:
            self._cache.clear()
        except Exception:
            pass

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc_value, traceback):
        self.close()


    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc_value, traceback):
        self.close()


# ---------------------------------------------------------------------------
# LocalAdapter：self.local，小型持久化 JSON 键值。迁移文档：Local 按
# Site.key 隔离；get(key, default)、set(key, value)、delete(key)，
# set/delete 回传 None；不存在时回传 None 或 get 的第二参数；App 清快取
# 不会删除 Local。
# FongMi 的 LocalAdapter 包一层 Java native。这里是纯 Python 版：内存
# dict + JSON 文件落盘。文件放在 App 的 filesDir/spider-local/
# <siteKey>.json（siteKey 为空时用 "default"）。拿不到 filesDir 时
# （桌面测试 / 没有 Activity）只放内存，并说明。
# 注意：我们这里 siteKey 恒为 ""（jar 不往 Python 里传 site key），所以
# 目前所有站共用一个 "default" 文件；要真按站隔离，需要 Java 侧把
# siteKey 注入进来（见 APPLY）。
# ---------------------------------------------------------------------------

class LocalAdapter:
    def __init__(self, site_key=""):
        self._site_key = site_key if isinstance(site_key, str) and site_key else "default"
        self._lock = threading.Lock()
        self._data = {}
        self._file = None
        self._persistent = False
        try:
            from com.github.catvod import Runtime

            activity = Runtime.activity()
            if activity is not None:
                files_dir = activity.getFilesDir()
                if files_dir is not None:
                    base = os.path.join(str(files_dir.getAbsolutePath()), "spider-local")
                    os.makedirs(base, exist_ok=True)
                    safe = "".join(c if (c.isalnum() or c in "-_") else "_" for c in self._site_key) or "default"
                    self._file = os.path.join(base, safe + ".json")
                    self._persistent = True
        except Exception:
            self._file = None
            self._persistent = False
        if self._file:
            try:
                with open(self._file, "r", encoding="utf-8") as f:
                    data = json.load(f)
                if isinstance(data, dict):
                    self._data = data
            except Exception:
                self._data = {}

    def _save(self):
        # 必须在 _lock 内调用。写失败就忽略（内存里还有，下次再说）。
        if not self._file:
            return
        try:
            tmp = self._file + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(self._data, f, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
            os.replace(tmp, self._file)
        except Exception:
            pass

    def get(self, key, default=None):
        if not isinstance(key, str):
            raise TypeError("Local key requires a string")
        with self._lock:
            return self._data.get(key, default)

    def set(self, key, value):
        if not isinstance(key, str):
            raise TypeError("Local key requires a string")
        # 先确认值能 JSON 序列化（和 FongMi 一样，allow_nan=False）。
        json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
        with self._lock:
            self._data[key] = value
            self._save()
        return None

    def delete(self, key):
        if not isinstance(key, str):
            raise TypeError("Local key requires a string")
        with self._lock:
            self._data.pop(key, None)
            self._save()
        return None


# ---------------------------------------------------------------------------
# DialogAdapter：self.dialog 的实现（第 11 期 fix25-dialog）。
# 结构照抄 FongMi runtime/dialog.py（fongmi 分支 chaquo/src/main/python/
# runtime/dialog.py），只把 Java 类名换成宿主自己的桥接
# com.github.warren_bank.webmonkey.spider.SpiderDialogBridge（见
# SpiderDialogBridge.java，合同与 FongMi 的 com.github.catvod.utils.Dialog
# 相同）：show(JSONObject options, Callback callback) 在工作线程阻塞，
# 等用户选完返回 {button, values} 的 JSONObject，取消时返回 null；
# close() 关掉。Callback 是桥接的嵌套接口，onAction(JSONObject event)
# 收 {button, values}，返回更新 dict（或 None）。
# JS 侧 this.dialog 仍是桩：jar 的 QuickJS 上下文是封闭的，JS 调不到宿主
# Java，见 spider-js-net-shim.js 里 __zakaDialog 的注释。
# ---------------------------------------------------------------------------

def _dialog_callback(callback):
    from java import dynamic_proxy, jclass

    json_object = jclass("org.json.JSONObject")

    class Callback(dynamic_proxy(jclass("com.github.warren_bank.webmonkey.spider.SpiderDialogBridge$Callback"))):
        def onAction(self, event):
            update = callback(json.loads(str(event)))
            if update is None:
                return None
            if not isinstance(update, dict):
                raise TypeError("Dialog action result must be a dict")
            return json_object(json.dumps(update, ensure_ascii=False, allow_nan=False))

    return Callback()


class DialogAdapter:
    def __init__(self):
        self._lock = threading.Lock()
        self._native = None
        self._closed = False

    def __call__(self, options, callback=None):
        if not isinstance(options, dict):
            raise TypeError("Dialog options must be a dict")
        if callback is not None and not callable(callback):
            raise TypeError("Dialog callback must be callable")
        from java import jclass

        with self._lock:
            if self._closed:
                raise RuntimeError("Dialog owner is closed")
            if self._native is None:
                self._native = jclass("com.github.warren_bank.webmonkey.spider.SpiderDialogBridge")()
            native = self._native
        json_object = jclass("org.json.JSONObject")
        callback = None if callback is None else _dialog_callback(callback)
        result = native.show(json_object(json.dumps(options, ensure_ascii=False, allow_nan=False)), callback)
        return None if result is None else json.loads(str(result))

    def close(self):
        with self._lock:
            if self._closed:
                return
            self._closed = True
            native = self._native
        if native is not None:
            native.close()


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
