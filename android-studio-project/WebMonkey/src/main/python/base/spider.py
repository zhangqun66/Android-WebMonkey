import json
import re
import requests
from lxml import etree
from urllib.parse import urlencode

from com.github.catvod import Proxy
from com.github.catvod.crawler import Spider as JavaSpider


class Spider:
    _instance = None

    def __init__(self):
        self.extend = ""

    def __new__(cls, *args, **kwargs):
        if cls.__dict__.get("_instance") is None:
            cls._instance = super().__new__(cls)
        return cls._instance

    def init(self, extend=""):
        pass

    # 第 11 期 fix21：经典 base 本来就该有的 HTTP 助手。UVod 这类 py
    # 蜘蛛全部走 self.post(url, data=..., headers=..., timeout=...) 取数，
    # 原版 FongMi 的 base 也没有这两个方法——它靠宿主的 NetAdapter；
    # sojar jar 是经典加载器，只认 base 里的 post/get。没有它们，
    # _post_api 一律抛 AttributeError 被吞掉，分类永远空列表。
    # 直接返回 requests 的 Response（有 .status_code/.text/.content/
    # .json()/.headers），和蜘蛛期望的接口一致。
    def get(self, url, **kwargs):
        return requests.get(url, **kwargs)

    # 第 11 期 fix22：改成经典 base 的显式签名（用户贴的经典 base
    # 原样），并显式设 utf-8 编码。fix21 的 **kwargs 透传版没设
    # encoding，个别中文页会乱码。json=None 只遮住本方法内的
    # json 模块名，方法体没用到 json 模块，没影响。
    def post(self, url, params=None, data=None, json=None, cookies=None, headers=None,
             timeout=5, verify=True, stream=False, allow_redirects=True):
        rsp = requests.post(url, params=params, data=data, json=json, cookies=cookies, headers=headers,
                            timeout=timeout, verify=verify, stream=stream, allow_redirects=allow_redirects)
        rsp.encoding = 'utf-8'
        return rsp

    def fetch(self, url, params=None, cookies=None, headers=None, timeout=5, verify=True, stream=False, allow_redirects=True):
        rsp = requests.get(url, params=params, cookies=cookies, headers=headers,
                           timeout=timeout, verify=verify, stream=stream, allow_redirects=allow_redirects)
        rsp.encoding = 'utf-8'
        return rsp

    def homeContent(self, filter):
        return {"class": []}

    def homeVideoContent(self):
        return {"list": []}

    def categoryContent(self, tid, pg, filter, extend):
        return {"list": []}

    def detailContent(self, ids):
        return {"list": []}

    def searchContent(self, key, quick, pg="1"):
        return {"list": []}

    def playerContent(self, flag, id, vipFlags):
        return {}

    def liveContent(self, url):
        return ""

    def proxy(self, params):
        return [404, "text/plain", ""]

    def isVideoFormat(self, url):
        return False

    def manualVideoCheck(self):
        return False

    def action(self, action):
        return {}

    def danmaku(self, id, emit):
        raise NotImplementedError("Spider does not support live danmaku")

    def destroy(self):
        pass

    def getActivity(self):
        from com.github.catvod import Runtime

        return Runtime.activity()

    def getDependence(self):
        return []

    def loadSpider(self, name):
        spider = self.runtime.spider(name)
        if hasattr(self, "net"):
            spider.net = self.net
            spider.local = self.local
            spider.js = self.js
        if hasattr(self, "dialog"):
            spider.dialog = self.dialog
        return spider

    def loadModule(self, name):
        return self.runtime.load_reference(name)

    def proxyUrl(self, params=None, local=True):
        params = {} if params is None else params
        if not isinstance(params, dict) or any(not isinstance(key, str) or not isinstance(value, str) for key, value in params.items()):
            raise TypeError("Proxy parameters require a dict with string keys and values")
        if not isinstance(local, bool):
            raise TypeError("Proxy local flag requires a boolean")
        if "do" in params or "siteKey" in params:
            raise ValueError("Reserved proxy parameter")
        url = str(Proxy.getUrl(local))
        query = urlencode({"do": "py", "siteKey": self.siteKey, **params})
        return url + "?" + query

    def danmakuUrl(self, id):
        return str(JavaSpider.danmakuUrl(self.siteKey, id))

    def log(self, msg):
        if isinstance(msg, (dict, list)):
            print(json.dumps(msg, ensure_ascii=False))
        else:
            print(f"{msg}")

    # 第 11 期 fix22：经典 base 的工具/缓存/代理方法（用户贴的经典
    # base 原样）。之前我们自带的 base 缺这 13 个方法，py 蜘蛛
    # 调 self.fetch / self.getCache / self.regStr 等会直接抛
    # AttributeError，和 UVod 缺 self.post 是同一个毛病。
    # getProxyUrl 用宿主真实的 Proxy.getUrl（不是经典文件里的
    # mock），localProxy/getCache/setCache/delCache 是桩。
    def regStr(self, reg, src, group=1):
        m = re.search(reg, src)
        return m.group(group) if m else ''

    def removeHtmlTags(self, src):
        clean = re.compile('<.*?>')
        return re.sub(clean, '', src)

    def cleanText(self, src):
        clean = re.sub('[\U0001F600-\U0001F64F\U0001F300-\U0001F5FF\U0001F680-\U0001F6FF\U0001F1E0-\U0001F1FF]', '', src)
        return clean

    def html(self, content):
        return etree.HTML(content)

    def str2json(self, s):
        return json.loads(s)

    def json2str(self, s):
        return json.dumps(s, ensure_ascii=False)

    def getProxyUrl(self, local=True):
        return str(Proxy.getUrl(local)) + "?do=py"

    def localProxy(self, param):
        return {}

    def getCache(self, key):
        return None

    def setCache(self, key, value):
        return 'succeed'

    def delCache(self, key):
        return 'succeed'

    def getName(self):
        return "Spider"

    @staticmethod
    def link(name, target):
        if not isinstance(target, dict):
            raise TypeError("link requires a target dict")
        target = json.dumps(target, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
        return f"[a=cr:{target}/]{name!s}[/a]"

    @staticmethod
    def page(items, pg, limit, total=None):
        pg = max(1, int(pg))
        if isinstance(limit, bool) or not isinstance(limit, int) or limit < 1:
            raise ValueError("page requires a positive limit")
        if total is None:
            total = len(items)
            items = items[(pg - 1) * limit : pg * limit]
        if isinstance(total, bool) or not isinstance(total, int) or total < 0:
            raise ValueError("page requires a nonnegative total")
        return {"list": items, "page": pg, "pagecount": max(1, (total + limit - 1) // limit), "limit": limit, "total": total}
