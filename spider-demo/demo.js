// demo.js — WebMonkey 蜘蛛演示源（JS 源）
//
// 用途：验证 jar 里的 JsExternalSpider（QuickJS）通路是否正常。
// 不是真实站点，全部返回静态演示数据；导出对象的方法名按
// com.github.catvod.spider.JsExternalSpider 的调用约定写：
//   init(cfg) / home(filter) / homeVod()
//   / category(tid, pg, filter, extend) / detail(id)
//   / search(key, quick[, pg]) / play(flag, id, vipFlags)
// 返回值：字符串直接返回，对象由宿主 JSON.stringify 序列化，
// 这里统一返回 JSON.stringify(...) 的字符串。
//
// 放置位置（手机上）：/storage/emulated/0/lz/js/demo.js
// 配置写法（spider-config.json 里一条 site）：
//   {"key":"js-demo","name":"JS演示","type":3,
//    "api":"csp_JsExternalSpider","ext":"/storage/emulated/0/lz/js/demo.js",
//    "searchable":1,"quickSearch":0,"filterable":0}

// 演示用播放地址：Mux 公开 HLS 测试流（不是央视内容，只用来验播放通路）
var TEST_STREAM = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8";

var COLUMNS = [
    {type_id: "TOPC1451464665008914", type_name: "今日说法"},
    {type_id: "TOPC1451528971114112", type_name: "新闻联播"},
    {type_id: "TOPC1451557052519584", type_name: "百家讲坛"},
    {type_id: "TOPC1451558976694518", type_name: "焦点访谈"},
    {type_id: "TOPC1451464884159276", type_name: "开讲啦"}
];

function demoVods(tid) {
    var vods = [];
    for (var i = 1; i <= 3; i++) {
        vods.push({
            vod_id: tid + "_demo_" + i,
            vod_name: "JS演示节目 " + i,
            vod_pic: "",
            vod_remarks: "演示",
            vod_year: "2026",
            vod_area: "演示",
            vod_actor: "",
            vod_content: "这是 JS 演示源的静态数据，用来验证 JsExternalSpider 通路。"
        });
    }
    return vods;
}

function demoVod(vodId) {
    if (!vodId) vodId = COLUMNS[0].type_id + "_demo_1";
    return {
        vod_id: vodId,
        vod_name: "JS演示节目 1",
        vod_pic: "",
        vod_remarks: "演示",
        vod_year: "2026",
        vod_area: "演示",
        vod_actor: "",
        vod_content: "这是 JS 演示源的静态数据，用来验证 JsExternalSpider 通路。",
        vod_play_from: "演示源",
        vod_play_url: "正片$" + TEST_STREAM
    };
}

var spider = {
    init: function(cfg) {
        return "";
    },
    home: function(filter) {
        return JSON.stringify({class: COLUMNS, filters: {}});
    },
    homeVod: function() {
        return JSON.stringify({list: []});
    },
    category: function(tid, pg, filter, extend) {
        if (!tid) tid = COLUMNS[0].type_id;
        // 第 6 期 fix3：演示数据只有 1 页，第 2 页起返回空，首页的无限滚动到头就停，
        // 不再重复加载同样的 3 条（pg 可能是数字也可能是字符串，都按字符串比）。
        if (pg != null && String(pg) !== "1") return JSON.stringify({list: []});
        return JSON.stringify({list: demoVods(tid)});
    },
    detail: function(id) {
        return JSON.stringify({list: [demoVod(id)]});
    },
    search: function(key, quick, pg) {
        var found = [];
        var k = key || "";
        for (var c = 0; c < COLUMNS.length; c++) {
            var vods = demoVods(COLUMNS[c].type_id);
            for (var i = 0; i < vods.length; i++) {
                if (k === "" || vods[i].vod_name.indexOf(k) >= 0) found.push(vods[i]);
            }
        }
        return JSON.stringify({list: found});
    },
    play: function(flag, id, vipFlags) {
        return JSON.stringify({parse: 0, jx: 0, url: TEST_STREAM, header: {}});
    }
};

// 标准 TVBox JS 源导出：宿主认 __JS_SPIDER__
globalThis.__JS_SPIDER__ = spider;
