// spider-js-net-shim.js — fix23-js
//
// New-style (FongMi new runtime) JS spider compatibility shim.
//
// WHAT IT IS
//   SpiderJsPreprocess (host, Java) prepends this file to a new-style .js
//   spider AFTER inlining its ES `import`ed sibling files, and hands the
//   combined file to the jar's JsExternalSpider (QuickJS). The jar already
//   handles `export default` -> __JS_SPIDER__ and calls home/homeVod/
//   category/detail/search/play/proxy by those names, and awaits async
//   results. What the jar does NOT provide is the new runtime's globals:
//   `net`, `js`, `crypto`, `TextEncoder`/`TextDecoder`, timers and
//   `htmlQuery` / `getDanmakuUrl`. This shim defines them.
//
// ORDERING
//   The jar evaluates its own injections (env, local, URL polyfill,
//   injectNativeMethods, http_wrap.js) BEFORE the business script, so this
//   shim may use the jar's globals: http, pdfa, pdfh, md5X, atob,
//   __proxyBase, console, local. It runs after http_wrap.js, so the
//   getProxyUrl override below deliberately replaces the jar's zero-arg
//   version (the jar only defines it `if (typeof ... !== 'function')`,
//   and this shim runs later).
//
// WHAT IS REAL / WHAT IS A STUB
//   REAL (backed by the jar's synchronous OkHttp `http`):
//     net.req / net.json / net.http / net.map / net.cached / net.sleep
//     (sleep resolves immediately — no real timer exists in this engine)
//     net.clearCache, js.eval, crypto.randomUUID, TextEncoder/TextDecoder,
//     htmlQuery (on pdfa/pdfh), getProxyUrl (params preserved in the URL).
//   STUB (throws a clear error; needs the 9978 local proxy service +
//   streaming, which is a separate project, NOT this round):
//     net.openStream / net.stream / net.connect (proxy FLV + danmaku).
//   STUB (no real scheduling; the engine has no timers):
//     setTimeout runs the callback on the next microtask; setInterval
//     never fires (danmaku heartbeat); clearTimeout/clearInterval no-op.
//   getDanmakuUrl returns "" so play() does not throw; the host player
//   ignores the danmaku field anyway. Danmaku itself is blocked (see above).
//
// fix24-js additions:
//   __zakaLocal (backing for class spiders' `this.local`): in-memory JSON
//   store with get/set/delete. One QuickJS context = one spider = one
//   site, so isolation holds; values are JSON round-tripped like the
//   native (which stores JSON text). The jar's classic `local` global is
//   a different object and is left alone.
//   __zakaDialog (backing for `this.dialog`): STUB that throws a clear
//   error — it CANNOT call the host Java bridge. The jar owns its QuickJS
//   context and only binds its own functions (http/pdfa/crypto/console);
//   it exposes no API to add a Java-backed global, and the host cannot
//   reach into the jar's context (the jar is obfuscated; reflecting into
//   it would be fragile). So JS has no Java-call path at all. The py side
//   (self.dialog) works because Chaquopy lets Python call Java directly
//   via jclass. A JS dialog would need a host local HTTP dialog endpoint
//   (a new local service, same family as the 9978 track) or a jar change.
//   Until then this.dialog throws instead of silently doing nothing.
//   Class spiders also use `this.siteKey` ("" — the jar never sets it,
//   same as the py side), `this.proxyUrl`/`this.danmakuUrl` (bound to
//   getProxyUrl/getDanmakuUrl below by the transpiled factory).
//
// CAVEATS
//   - net.json returns {error: msg} on transport/JSON failure (the sample
//     checks result.error). FongMi's native jsonText throws instead; the
//     sample's own checks work with either, {error} gives better messages.
//   - net.cached is in-memory only (persist:true is ignored); values are
//     JSON round-tripped like the native (which stores JSON text).
//   - net.req content is always text (buffer==3 bytes is not supported;
//     the jar's http cannot return bytes).
//   - htmlQuery zips per-field pdfa columns by index; if a field is missing
//     on some elements the columns can misalign (pdfa skips nulls).
//   - This file must not contain a line starting with `import ` or
//     `export ` (the jar's prepareScript strips those).

(function() {
    "use strict";

    // ---------- crypto.randomUUID ----------
    // The engine has no `crypto`; init() needs randomUUID for deviceId.
    if (typeof globalThis.crypto === "undefined") {
        globalThis.crypto = {
            randomUUID: function() {
                return "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, function(c) {
                    var r = Math.random() * 16 | 0;
                    var v = c === "x" ? r : (r & 0x3 | 0x8);
                    return v.toString(16);
                });
            }
        };
    }

    // ---------- TextEncoder / TextDecoder (UTF-8) ----------
    // Needed at load time: game_live_protocol.js does
    // `const encoder = new TextEncoder()` at top level.
    if (typeof globalThis.TextEncoder === "undefined") {
        globalThis.TextEncoder = function() {};
        globalThis.TextEncoder.prototype.encode = function(str) {
            str = String(str);
            var bytes = [];
            for (var i = 0; i < str.length; i++) {
                var code = str.charCodeAt(i);
                if (code < 0x80) {
                    bytes.push(code);
                } else if (code < 0x800) {
                    bytes.push(0xC0 | (code >> 6), 0x80 | (code & 0x3F));
                } else if (code >= 0xD800 && code <= 0xDBFF) {
                    var lo = (i + 1 < str.length) ? str.charCodeAt(i + 1) : 0;
                    if (lo >= 0xDC00 && lo <= 0xDFFF) {
                        var cp = 0x10000 + ((code - 0xD800) << 10) + (lo - 0xDC00);
                        bytes.push(0xF0 | (cp >> 18), 0x80 | ((cp >> 12) & 0x3F), 0x80 | ((cp >> 6) & 0x3F), 0x80 | (cp & 0x3F));
                        i++;
                    } else {
                        bytes.push(0xEF, 0xBF, 0xBD);
                    }
                } else if (code >= 0xDC00 && code <= 0xDFFF) {
                    bytes.push(0xEF, 0xBF, 0xBD);
                } else {
                    bytes.push(0xE0 | (code >> 12), 0x80 | ((code >> 6) & 0x3F), 0x80 | (code & 0x3F));
                }
            }
            return new Uint8Array(bytes);
        };
    }
    if (typeof globalThis.TextDecoder === "undefined") {
        globalThis.TextDecoder = function() {};
        globalThis.TextDecoder.prototype.decode = function(input) {
            var bytes = input;
            if (bytes instanceof ArrayBuffer) bytes = new Uint8Array(bytes);
            var out = "";
            var i = 0;
            while (i < bytes.length) {
                var b0 = bytes[i++];
                if (b0 < 0x80) { out += String.fromCharCode(b0); continue; }
                var b1 = (i < bytes.length) ? bytes[i++] : 0;
                if ((b0 & 0xE0) === 0xC0) { out += String.fromCharCode(((b0 & 0x1F) << 6) | (b1 & 0x3F)); continue; }
                var b2 = (i < bytes.length) ? bytes[i++] : 0;
                if ((b0 & 0xF0) === 0xE0) { out += String.fromCharCode(((b0 & 0x0F) << 12) | ((b1 & 0x3F) << 6) | (b2 & 0x3F)); continue; }
                var b3 = (i < bytes.length) ? bytes[i++] : 0;
                if ((b0 & 0xF8) === 0xF0) {
                    var cp = ((b0 & 0x07) << 18) | ((b1 & 0x3F) << 12) | ((b2 & 0x3F) << 6) | (b3 & 0x3F);
                    cp -= 0x10000;
                    out += String.fromCharCode(0xD800 + (cp >> 10), 0xDC00 + (cp & 0x3FF));
                    continue;
                }
                out += "\uFFFD";
            }
            return out;
        };
    }

    // ---------- timers (stubs: no real scheduling in this engine) ----------
    var __zakaTimerId = 0;
    if (typeof globalThis.setTimeout === "undefined") {
        globalThis.setTimeout = function(fn, ms) {
            var id = ++__zakaTimerId;
            var args = Array.prototype.slice.call(arguments, 2);
            // No event loop here; run on the next microtask so `await
            // net.sleep(x)` still resolves (immediately, without a real delay).
            Promise.resolve().then(function() { fn.apply(null, args); });
            return id;
        };
        globalThis.clearTimeout = function(id) { /* cannot cancel a queued microtask */ };
    }
    if (typeof globalThis.setInterval === "undefined") {
        globalThis.setInterval = function(fn, ms) {
            // Never fires: danmaku heartbeat etc. stay silent (danmaku is
            // blocked anyway, see net.connect below).
            return ++__zakaTimerId;
        };
        globalThis.clearInterval = function(id) {};
    }

    // ---------- net ----------
    // Backed by the jar's synchronous `http(url, options)` (OkHttp).
    // The jar's http returns {code, status, content, body, data, text,
    // headers, error}. Options it understands: method, headers, body/data,
    // params (GET query), timeout. It does NOT understand postType, so we
    // translate postType+data into body+Content-Type here.
    function __zakaEncodeForm(data) {
        var parts = [];
        for (var k in data) {
            if (!Object.prototype.hasOwnProperty.call(data, k)) continue;
            var v = data[k];
            parts.push(encodeURIComponent(k) + "=" + encodeURIComponent(v === undefined || v === null ? "" : String(v)));
        }
        return parts.join("&");
    }

    function __zakaRequestOptions(options) {
        options = options || {};
        var out = {};
        var method = String(options.method || "GET").toUpperCase();
        out.method = method;
        var headers = {};
        if (options.headers) {
            for (var hk in options.headers) {
                if (Object.prototype.hasOwnProperty.call(options.headers, hk)) headers[hk] = options.headers[hk];
            }
        }
        if (options.params) out.params = options.params;
        if (options.timeout) out.timeout = options.timeout;
        var hasBody = options.body !== undefined && options.body !== null;
        var data = options.data;
        if ((method === "POST" || method === "PUT" || method === "PATCH") && !hasBody && data !== undefined && data !== null) {
            var postType = String(options.postType || "form").toLowerCase();
            var contentType = headers["Content-Type"] || headers["content-type"] || "";
            if (postType === "json") {
                out.body = (typeof data === "string") ? data : JSON.stringify(data);
                if (!contentType) headers["Content-Type"] = "application/json; charset=utf-8";
            } else if (postType === "text") {
                out.body = String(data);
            } else {
                // "form" (and default): url-encoded
                out.body = (typeof data === "string") ? data : __zakaEncodeForm(data);
                if (!contentType) headers["Content-Type"] = "application/x-www-form-urlencoded; charset=utf-8";
            }
        } else if (hasBody) {
            out.body = options.body;
        }
        out.headers = headers;
        return out;
    }

    function __zakaNetUnavailable(name) {
        throw new Error(name + " 需要本地 9978 代理/流服务，当前版本未实现");
    }

    var __zakaNetCache = new Map();

    globalThis.net = {
        // net.http(url, options) -> the jar's http response shape
        // {code, status, content, body, data, text, headers, error}
        http: function(url, options) {
            return http(url, __zakaRequestOptions(options));
        },
        // net.req(url, options) -> {code, headers, contentType, content}
        // (content is always text here; buffer==3 bytes is not supported)
        req: async function(url, options) {
            var resp = await globalThis.net.http(url, options);
            var headers = {};
            try {
                var h = resp.headers;
                if (h) {
                    for (var k in h) headers[k] = h[k];
                }
            } catch (e) {}
            var contentType = headers["content-type"] || headers["Content-Type"] || "";
            return {code: resp.code || 0, headers: headers, contentType: contentType, content: resp.content || ""};
        },
        // net.json(url, options) -> parsed JSON body, or {error: msg}
        json: async function(url, options) {
            var resp = await globalThis.net.http(url, options);
            if (resp.error || resp.code < 200 || resp.code >= 300) {
                return {error: resp.error || ("HTTP " + resp.code)};
            }
            try {
                return JSON.parse(resp.content);
            } catch (e) {
                return {error: "JSON 解析失败: " + e.message};
            }
        },
        // net.map(items, fn, limit) -> results in order, at most `limit`
        // mappers running at once (default 4, same as FongMi).
        map: async function(items, fn, limit) {
            items = Array.prototype.slice.call(items);
            limit = (typeof limit === "number" && limit >= 1) ? Math.floor(limit) : 4;
            var results = new Array(items.length);
            var next = 0;
            async function worker() {
                while (true) {
                    var i = next++;
                    if (i >= items.length) return;
                    results[i] = await fn(items[i], i);
                }
            }
            var workers = [];
            var n = Math.min(limit, items.length);
            for (var w = 0; w < n; w++) workers.push(worker());
            await Promise.all(workers);
            return results;
        },
        // net.cached(key, {ttl, stale, persist}, loader) -> cached value.
        // In-memory only (persist is ignored); values are JSON round-tripped
        // like the native (which stores JSON text).
        cached: async function(key, options, loader) {
            options = options || {};
            var ttl = (typeof options.ttl === "number") ? options.ttl : 0;
            var now = Date.now();
            var entry = __zakaNetCache.get(key);
            if (entry) {
                // Entry lifetime was fixed at store time (now + ttl then);
                // ttl==0 means it expired immediately (same as the native).
                if (now < entry.expire) return JSON.parse(entry.value);
                if (options.stale) return JSON.parse(entry.value);
            }
            var value = await loader();
            try {
                var text = JSON.stringify(value);
                if (text !== undefined) __zakaNetCache.set(key, {value: text, expire: now + ttl});
            } catch (e) {}
            return value;
        },
        clearCache: function(key) {
            if (key === undefined || key === null) __zakaNetCache.clear();
            else __zakaNetCache.delete(key);
        },
        // net.sleep(ms): no real delay in this engine; resolves on the next
        // microtask (the retry loops that use it just proceed immediately).
        sleep: function(ms) {
            return new Promise(function(resolve) { setTimeout(resolve, ms); });
        },
        // Streaming / socket: NOT implemented in this round (needs the 9978
        // local proxy service + a streaming proxyLocal; see APPLY doc).
        openStream: function(url, options) { __zakaNetUnavailable("net.openStream"); },
        stream: function(source, options) { __zakaNetUnavailable("net.stream"); },
        connect: function(url, options, callback) { __zakaNetUnavailable("net.connect"); }
    };

    // ---------- js.eval ----------
    // FongMi's JsAdapter.eval(source, options): evaluates JS with
    // options.globals injected as variables, returns the value.
    // Implemented with direct eval: the completion value of the last
    // statement is returned, so `...; ub98484234(rid, did, tt);` yields
    // the call's return value (a query string for Douyu signing).
    globalThis.js = {
        eval: function(code, options) {
            var globals = (options && options.globals) || {};
            var names = Object.keys(globals);
            var decl = "";
            for (var i = 0; i < names.length; i++) {
                decl += "var " + names[i] + " = __zakaEvalGlobals[" + JSON.stringify(names[i]) + "];\n";
            }
            var __zakaEvalGlobals = globals;
            return eval(decl + String(code));
        }
    };

    // ---------- getProxyUrl (override the jar's zero-arg version) ----------
    // The new runtime calls getProxyUrl({live: "douyu:123", ...}) and expects
    // the params encoded into the proxy URL. The jar's version drops them
    // (returns the bare base), which would make every live play URL lose
    // its room/cdn. Params are preserved here as a query string; the URL
    // still points at the 9978 proxy, which does not exist yet — playback
    // through it stays blocked until the 9978 service is built.
    globalThis.getProxyUrl = function(params) {
        var base = globalThis.__proxyBase || "http://127.0.0.1:9978/proxy";
        if (params === undefined || params === null) return base;
        if (typeof params === "string") {
            if (!params) return base;
            return base + (base.indexOf("?") >= 0 ? "&" : "?") + params;
        }
        var parts = [];
        for (var k in params) {
            if (!Object.prototype.hasOwnProperty.call(params, k)) continue;
            var v = params[k];
            parts.push(encodeURIComponent(k) + "=" + encodeURIComponent(v === undefined || v === null ? "" : String(v)));
        }
        if (!parts.length) return base;
        return base + (base.indexOf("?") >= 0 ? "&" : "?") + parts.join("&");
    };

    // ---------- getDanmakuUrl ----------
    // play() attaches result.danmaku = [{url: getDanmakuUrl(id)}]; the jar
    // has no such global, so without this play() throws ReferenceError.
    // Danmaku needs net.connect (not implemented this round), so return ""
    // (the host player ignores the danmaku field anyway).
    globalThis.getDanmakuUrl = function(id) { return ""; };

    // ---------- __zakaLocal (fix24-js: backing for class spiders' this.local) ----------
    // Per-site JSON store: get(key, defaultValue) / set(key, value) /
    // delete(key). set/delete return nothing. In-memory only; values are
    // JSON round-tripped like the native (which stores JSON text).
    var __zakaLocalStore = {};
    globalThis.__zakaLocal = {
        get: function(key, defaultValue) {
            var k = String(key);
            if (!Object.prototype.hasOwnProperty.call(__zakaLocalStore, k)) return defaultValue;
            try { return JSON.parse(__zakaLocalStore[k]); } catch (e) { return __zakaLocalStore[k]; }
        },
        set: function(key, value) {
            var k = String(key);
            try { __zakaLocalStore[k] = JSON.stringify(value); }
            catch (e) { __zakaLocalStore[k] = value; }
        },
        delete: function(key) { delete __zakaLocalStore[String(key)]; }
    };

    // ---------- __zakaDialog (fix25-dialog: still a stub, see header) ----------
    // JS cannot call the host Java bridge: the jar owns its QuickJS context
    // and only binds its own functions (http/pdfa/crypto/console). There is
    // no Java-call path from the jar's JS to host Java. The py side
    // (self.dialog) works because Chaquopy lets Python call Java via jclass.
    // A JS dialog would need a host local HTTP dialog endpoint or a jar
    // change; until then this.dialog throws a clear error.
    globalThis.__zakaDialog = function(options, callback) {
        throw new Error("dialog 在 JS 侧暂不可用：jar 的 QuickJS 上下文是封闭的，JS 调不到宿主 Java 桥接（py 的 self.dialog 已可用；JS 需要宿主本地 HTTP 对话端点或 jar 改动）");
    };

    // ---------- htmlQuery ----------
    // htmlQuery(html, {queries: {name: {selector, fields: {field:
    // {selector?, attribute?}}}}}) -> {name: [{field: value, ...}]}.
    // Implemented on the jar's pdfa (Jsoup-backed): each field is one pdfa
    // column over the original html, zipped by index. A field with only an
    // attribute reads that attribute of the matched element; with a nested
    // selector it reads the attribute/text of the first nested match.
    globalThis.htmlQuery = function(html, spec) {
        var result = {};
        var queries = (spec && spec.queries) || {};
        for (var name in queries) {
            if (!Object.prototype.hasOwnProperty.call(queries, name)) continue;
            var q = queries[name] || {};
            var selector = q.selector || "";
            var fields = q.fields || {};
            var columns = {};
            var count = 0;
            for (var field in fields) {
                if (!Object.prototype.hasOwnProperty.call(fields, field)) continue;
                var f = fields[field] || {};
                var rule = selector;
                if (f.selector) rule += "&&" + f.selector;
                if (f.attribute) rule += "&&" + f.attribute;
                else rule += "&&text";
                var values = pdfa(html, rule);
                columns[field] = values;
                if (values.length > count) count = values.length;
            }
            var list = [];
            for (var i = 0; i < count; i++) {
                var item = {};
                for (var field2 in fields) {
                    if (!Object.prototype.hasOwnProperty.call(fields, field2)) continue;
                    var arr = columns[field2] || [];
                    item[field2] = (i < arr.length) ? arr[i] : "";
                }
                list.push(item);
            }
            result[name] = list;
        }
        return result;
    };
})();
