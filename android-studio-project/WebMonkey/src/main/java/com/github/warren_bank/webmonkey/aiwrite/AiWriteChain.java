package com.github.warren_bank.webmonkey.aiwrite;

import java.util.ArrayList;
import java.util.List;

/**
* AiWriteChain：写源时收集到的四阶段特征（共享状态）。
*
* 浏览器（主 WebView 里逛站、点提取）和写源逻辑（组装提示词、发给 AI）
* 都读这一份。字段含义照 Aizy：stepHome 首页、categoryChainList 分类
* （可多条）、stepDetail 详情选集、stepPlay 播放凭据、lastSniffedVideoUrl
* 嗅探到的直链（v1 在主浏览器里不做网络嗅探，这个字段一般为空，只作
* 提示词里的占位）。
*/
public class AiWriteChain {
public String stepHome = "";
public List<String> categoryChainList = new ArrayList<String>();
public String stepDetail = "";
public String stepPlay = "";
public String lastSniffedVideoUrl = "";
public String lastSniffedReferer = "";

public void clear() {
stepHome = "";
categoryChainList.clear();
stepDetail = "";
stepPlay = "";
lastSniffedVideoUrl = "";
lastSniffedReferer = "";
}

public boolean isEmpty() {
return stepHome.length() == 0
&& categoryChainList.isEmpty()
&& stepDetail.length() == 0
&& stepPlay.length() == 0
&& lastSniffedVideoUrl.length() == 0;
}

/** 面板状态行：首页[已录/空] → 分类[N] → 详情[已录/空] → 播放[已录/空]。 */
public String statusText() {
String home = stepHome.length() > 0? "首页[已录]": "首页[空]";
String cat = "分类[" + categoryChainList.size() + "个]";
String det = stepDetail.length() > 0? "详情[已录]": "详情[空]";
String ply = stepPlay.length() > 0? "播放[已录]"
: (lastSniffedVideoUrl.length() > 0? "播放[已捕获流]": "播放[空]");
return "" + home + " ➔ " + cat + " ➔ " + det + " ➔ " + ply;
}
}
