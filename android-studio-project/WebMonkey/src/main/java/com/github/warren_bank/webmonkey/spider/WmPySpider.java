package com.github.warren_bank.webmonkey.spider;

import android.content.Context;
import com.github.catvod.crawler.Spider;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class WmPySpider extends Spider {

    private Object pyModule = null;
    private Object jsonModule = null; 

    private Class<?> pythonClass;
    private Object pythonInstance;
    private Method getModuleMethod;
    private Class<?> pyObjectClass;
    private Method callAttrMethod;
    private Method toStringMethod;
    private Method toJavaMethod;     // 用于将 Python 对象转为 Java 原生类型
    private Method asListMethod;     // 用于将 Python list 转为 Java List

    @Override
    public void init(Context context, String extend) {
        try { super.init(context, extend); } catch (Throwable ignored) {}

        if (extend == null || extend.isEmpty()) {
            extend = "/storage/emulated/0/lz/py/sy/apple.py";
        }

        File scriptFile = new File(extend);

        try {
            initPythonEnv(context);
            
            if (scriptFile.exists()) {
                loadExternalScript(extend);
                // 注入 TVBox 壳的代理能力给 Python
                injectProxyCapability();
                callPythonMethod("init", extend);
            }
        } catch (Throwable ignored) {
        }
    }

    private void initPythonEnv(Context context) throws Exception {
        pythonClass = Class.forName("com.chaquo.python.Python");
        
        Method isStartedMethod = pythonClass.getMethod("isStarted");
        boolean isStarted = (boolean) isStartedMethod.invoke(null);
        
        if (!isStarted) {
            Class<?> androidPlatformClass = Class.forName("com.chaquo.python.android.AndroidPlatform");
            Constructor<?> constructor = androidPlatformClass.getConstructor(Context.class);
            Object platform = constructor.newInstance(context);
            
            Class<?> pythonPlatformClass = Class.forName("com.chaquo.python.PythonPlatform");
            Method startMethod = pythonClass.getMethod("start", pythonPlatformClass);
            startMethod.invoke(null, platform);
        }

        Method getInstance = pythonClass.getMethod("getInstance");
        pythonInstance = getInstance.invoke(null);
        
        pyObjectClass = Class.forName("com.chaquo.python.PyObject");
        getModuleMethod = pythonClass.getMethod("getModule", String.class);
        callAttrMethod = pyObjectClass.getMethod("callAttr", String.class, Object[].class);
        toStringMethod = pyObjectClass.getMethod("toString");
        toJavaMethod = pyObjectClass.getMethod("toJava", Class.class);
        asListMethod = pyObjectClass.getMethod("asList");

        jsonModule = getModuleMethod.invoke(pythonInstance, "json");
    }

    private Object safeCallAttr(Object targetPyObj, String funcName, Object... args) throws Exception {
        if (targetPyObj == null) return null;
        Object[] finalArgs = (args == null) ? new Object[0] : args;
        return callAttrMethod.invoke(targetPyObj, new Object[]{ funcName, finalArgs });
    }

    private void loadExternalScript(String filePath) throws Exception {
        File file = new File(filePath);
        String dirPath = file.getParent(); 
        if (dirPath == null) dirPath = "";
        
        String escapedDirPath = dirPath.replace("\\", "\\\\").replace("'", "\\'");
        String escapedFilePath = filePath.replace("\\", "\\\\").replace("'", "\\'");

        Object builtins = getModuleMethod.invoke(pythonInstance, "builtins");
        Object globalsDict = safeCallAttr(builtins, "dict");
        
        String loaderScript = 
            "import sys\n" +
            "import os\n" +
            "import importlib.util\n" +
            "try:\n" +
            "    path_to_add = '" + escapedDirPath + "'\n" +
            "    if path_to_add not in sys.path:\n" +
            "        sys.path.append(path_to_add)\n" + 
            "    \n" +
            "    file_path = '" + escapedFilePath + "'\n" +
            "    module_name = 'dynamic_spider_mod'\n" + 
            "    \n" +
            "    spec = importlib.util.spec_from_file_location(module_name, file_path)\n" +
            "    if spec and spec.loader:\n" +
            "        loaded_module = importlib.util.module_from_spec(spec)\n" +
            "        sys.modules[module_name] = loaded_module\n" +
            "        spec.loader.exec_module(loaded_module)\n" +
            "    else:\n" +
            "        loaded_module = None\n" +
            "except Exception as e:\n" +
            "    pass";

        safeCallAttr(builtins, "exec", loaderScript, globalsDict);
        Object loadedModule = safeCallAttr(globalsDict, "get", "loaded_module");

        if (loadedModule == null) return;
        
        try {
            Object spiderClass = safeCallAttr(loadedModule, "__getattribute__", "Spider");
            if (spiderClass != null) {
                pyModule = safeCallAttr(spiderClass, "__call__");
            } else {
                pyModule = loadedModule;
            }
        } catch (Exception e) {
            pyModule = loadedModule;
        }
    }

    /**
     * 向 Python 注入 getProxyUrl 方法，激活 hongguo.py 中的原生代理分支
     */
    private void injectProxyCapability() {
        if (pyModule == null) return;
        try {
            // 获取 TVBox 壳环境提供的本地代理 URL（通常是 http://127.0.0.1:9978/proxy?do=py）
            String proxyUrl = "";
            try {
                Method getProxyMethod = getClass().getMethod("getProxyUrl");
                proxyUrl = (String) getProxyMethod.invoke(this);
            } catch (Throwable t) {
                // 如果父类没有实现，兜底为默认格式
                proxyUrl = "http://127.0.0.1:9978/proxy?do=py";
            }

            if (proxyUrl != null && !proxyUrl.isEmpty()) {
                Object builtins = getModuleMethod.invoke(pythonInstance, "builtins");
                String injectCode = "def _get_proxy(): return '" + proxyUrl + "'\n" +
                                    "setattr(target, 'getProxyUrl', _get_proxy)";
                Object localDict = safeCallAttr(builtins, "dict");
                safeCallAttr(localDict, "__setitem__", "target", pyModule);
                safeCallAttr(builtins, "exec", injectCode, localDict);
            }
        } catch (Throwable ignored) {
        }
    }

    private String callPythonMethod(String funcName, Object... args) {
        if (pyModule == null) return "";
        try {
            Object resultObj = safeCallAttr(pyModule, funcName, args);
            if (resultObj == null) return "";

            String resultStr;
            try {
                if (jsonModule != null) {
                    Object jsonStrObj = callAttrMethod.invoke(jsonModule, "dumps", new Object[]{resultObj});
                    resultStr = (String) toStringMethod.invoke(jsonStrObj);
                } else {
                    resultStr = (String) toStringMethod.invoke(resultObj);
                }
            } catch (Exception e) {
                resultStr = (String) toStringMethod.invoke(resultObj);
            }

            return resultStr;
        } catch (Exception e) {
            return "";
        }
    }

    // ========== 健全的 TVBox 代理机制核心实现 ==========

    @Override
    public Object[] proxyLocal(Map<String, String> params) {
        if (pyModule == null || params == null) return null;
        try {
            // 1. 将 Java Map 转为 JSON 传给 Python
            String jsonParams = new JSONObject(params).toString();
            Object pyParams = safeCallAttr(jsonModule, "loads", jsonParams);

            // 2. 依次尝试调用 Python 的 localProxy 或 proxy 方法
            Object resultObj = null;
            try {
                resultObj = safeCallAttr(pyModule, "localProxy", pyParams);
            } catch (Throwable t) {
                resultObj = safeCallAttr(pyModule, "proxy", pyParams);
            }

            if (resultObj == null) return null;

            // 3. 解包 Python 的返回值：[code, mime, bytes_data]
            List<?> list = (List<?>) asListMethod.invoke(resultObj);
            if (list == null || list.size() < 3) return null;

            // 提取状态码 (int)
            Object codeObj = toJavaMethod.invoke(list.get(0), Integer.class);
            int code = (codeObj instanceof Integer) ? (Integer) codeObj : 200;

            // 提取 MIME 类型 (String)
            String mime = (String) toJavaMethod.invoke(list.get(1), String.class);

            // 提取二进制流并转化为 Java 的 ByteArrayInputStream
            byte[] data = (byte[]) toJavaMethod.invoke(list.get(2), byte[].class);
            ByteArrayInputStream inputStream = new ByteArrayInputStream(data != null ? data : new byte[0]);

            // 4. 返回符合 TVBox NanoHTTPD 规范的响应数组
            return new Object[] { code, mime, inputStream };

        } catch (Throwable e) {
            e.printStackTrace();
            return null;
        }
    }

    @Override
    public void destroy() {
        // 销毁时通知 Python 清理本地缓存和内存
        callPythonMethod("destroy");
        super.destroy();
    }

    // ========== 基础接口透传 ==========

    @Override
    public String homeContent(boolean filter) {
        return callPythonMethod("homeContent", filter);
    }

    @Override
    public String homeVideoContent() {
        return callPythonMethod("homeVideoContent");
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) {
        Object pyExtend = null;
        try {
            if (extend != null && !extend.isEmpty() && jsonModule != null) {
                String jsonStr = new JSONObject(extend).toString();
                pyExtend = safeCallAttr(jsonModule, "loads", jsonStr);
            } else {
                if (jsonModule != null) {
                    pyExtend = safeCallAttr(jsonModule, "loads", "{}");
                }
            }
        } catch (Exception e) {
            pyExtend = extend;
        }
        return callPythonMethod("categoryContent", tid, pg, filter, pyExtend);
    }

@Override
    public String detailContent(List<String> ids) {
        if (ids == null || ids.isEmpty()) return "";
        String videoId = ids.get(0);
        
        try {
            // 【核心修复】：通过 json.loads 传给 Python 原生 list，杜绝生成 jarray 包装对象
            Object pyIds = (jsonModule != null)
                    ? safeCallAttr(jsonModule, "loads", "[\"" + videoId + "\"]")
                    : new String[]{ videoId };

            return callPythonMethod("detailContent", pyIds);
        } catch (Exception e) {
            return "";
        }
    }

    @Override
    public String searchContent(String key, boolean quick) {
        return callPythonMethod("searchContent", key, quick);
    }

    // fix80h：SiteApi 调的是 3 参数版 searchContent(key, quick, pg)，
    // 之前 WmPySpider 只覆写了 2 参数版，3 参数版掉回基类 Spider，
    // 基类直接 return ""，所以所有 py 源搜索都是空（len=0）。
    // 补上 3 参数版，把 pg 透传给 Python（py 的 searchContent 本来就
    // 有 pg 参数，默认 "1"）。JS 源同病，见 WmJsSpider。
    @Override
    public String searchContent(String key, boolean quick, String pg) {
        return callPythonMethod("searchContent", key, quick,
                (pg == null || pg.length() == 0) ? "1" : pg);
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) {
        Object[] vipFlagsArray = (vipFlags != null) ? vipFlags.toArray() : new Object[0];
        return callPythonMethod("playerContent", flag, id, vipFlagsArray);
    }
}