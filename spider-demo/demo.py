# demo.py — WebMonkey 蜘蛛演示源（PY 源）
#
# 用途：验证 jar 里的 PyExternalSpider（chaquo）通路是否正常。
# 不是真实站点，全部返回静态演示数据；方法签名按
# com.github.catvod.spider.PyExternalSpider 的调用约定写：
#   init(cfg) / homeContent(filter) / homeVideoContent()
#   / categoryContent(tid, pg, filter, extend: dict)
#   / detailContent(ids: list) / searchContent(key, quick[, pg])
#   / playerContent(flag, id, vipFlags: list)
# 返回值：str 原样返回，dict/list 由宿主 json.dumps 序列化。
#
# 放置位置（手机上）：/storage/emulated/0/lz/py/demo.py
# 配置写法（spider-config.json 里一条 site）：
#   {"key":"py-demo","name":"PY演示","type":3,
#    "api":"csp_PyExternalSpider","ext":"/storage/emulated/0/lz/py/demo.py",
#    "searchable":1,"quickSearch":0,"filterable":0}
# ext 也可以写 JSON：{"path":"/storage/emulated/0/lz/py/demo.py"}

import json

# 演示用播放地址：Mux 公开 HLS 测试流（不是央视内容，只用来验播放通路）
TEST_STREAM = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"

COLUMNS = [
    {"type_id": "TOPC1451464665008914", "type_name": "今日说法"},
    {"type_id": "TOPC1451528971114112", "type_name": "新闻联播"},
    {"type_id": "TOPC1451557052519584", "type_name": "百家讲坛"},
    {"type_id": "TOPC1451558976694518", "type_name": "焦点访谈"},
    {"type_id": "TOPC1451464884159276", "type_name": "开讲啦"},
]


def _demo_vods(tid):
    vods = []
    for i in range(1, 4):
        vods.append({
            "vod_id": tid + "_demo_" + str(i),
            "vod_name": "PY演示节目 " + str(i),
            "vod_pic": "",
            "vod_remarks": "演示",
            "vod_year": "2026",
            "vod_area": "演示",
            "vod_actor": "",
            "vod_content": "这是 PY 演示源的静态数据，用来验证 PyExternalSpider 通路。",
        })
    return vods


class Spider:
    def init(self, ext=""):
        return ""

    def homeContent(self, filter):
        return {"class": COLUMNS, "filters": {}}

    def homeVideoContent(self):
        return {"list": []}

    def categoryContent(self, tid, pg, filter, extend):
        if tid is None or tid == "":
            tid = COLUMNS[0]["type_id"]
        # 第 6 期 fix3：演示数据只有 1 页，第 2 页起返回空，首页的无限滚动到头就停，
        # 不再重复加载同样的 3 条（pg 可能是 int 也可能是 str，都按 str 比）。
        if pg is not None and str(pg) != "1":
            return {"list": []}
        return {"list": _demo_vods(tid)}

    def detailContent(self, ids):
        vod_id = ""
        if ids is not None and len(ids) > 0:
            vod_id = ids[0]
        if vod_id == "":
            vod_id = COLUMNS[0]["type_id"] + "_demo_1"
        vod = {
            "vod_id": vod_id,
            "vod_name": "PY演示节目 1",
            "vod_pic": "",
            "vod_remarks": "演示",
            "vod_year": "2026",
            "vod_area": "演示",
            "vod_actor": "",
            "vod_content": "这是 PY 演示源的静态数据，用来验证 PyExternalSpider 通路。",
            "vod_play_from": "演示源",
            "vod_play_url": "正片$" + TEST_STREAM,
        }
        return {"list": [vod]}

    def searchContent(self, key, quick, pg="1"):
        key = "" if key is None else str(key)
        found = []
        for tid in [c["type_id"] for c in COLUMNS]:
            for vod in _demo_vods(tid):
                if key == "" or key in vod["vod_name"]:
                    found.append(vod)
        return {"list": found}

    def playerContent(self, flag, id, vipFlags):
        return {"parse": 0, "jx": 0, "url": TEST_STREAM, "header": {}}
